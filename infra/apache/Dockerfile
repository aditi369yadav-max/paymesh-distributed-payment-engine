FROM httpd:2.4-alpine
COPY paymesh.conf /usr/local/apache2/conf/extra/paymesh.conf
RUN echo "Include conf/extra/paymesh.conf" >> /usr/local/apache2/conf/httpd.conf
